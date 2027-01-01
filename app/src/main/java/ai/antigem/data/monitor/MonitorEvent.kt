package ai.antigem.data.monitor

import ai.antigem.crash.CrashReportScrubber
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

@Serializable
enum class MonitorSeverity(val rank: Int, val label: String) {
    DEBUG(0, "Debug"),
    INFO(1, "Info"),
    WARNING(2, "Warning"),
    ERROR(3, "Error"),
    CRITICAL(4, "Critical")
}

@Serializable
enum class MonitorCategory(val label: String) {
    CRASH("Crash"),
    ANR("ANR"),
    PROCESS_EXIT("Process Exit"),
    MEMORY("Memory"),
    IO_LAG("IO Lag"),
    AGENT("Agent"),
    API("API"),
    TIMEOUT("Timeout"),
    VOICE("Voice"),
    AUTOMATION("Automation"),
    BACKGROUND_SERVICE("Service"),
    DIAGNOSTICS("Diagnostics"),
    SYSTEM("System")
}

@Serializable
enum class AiAnalysisStatus(val label: String) {
    NONE("Not analyzed"),
    PENDING("Queued"),
    ANALYZED("Analyzed"),
    SKIPPED_OFFLINE("Offline (queued)"),
    SKIPPED_CONSENT("Consent required"),
    FAILED("Analysis failed")
}

/**
 * A single persistent, scrubbed monitoring event stored as one JSON line in events.jsonl.
 * Never holds raw credentials, API keys, or private chat text.
 */
@Serializable
data class MonitorEvent(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val timestampIso: String = MonitorTime.formatIso(timestampMs),
    val timezoneId: String = MonitorTime.currentTimezoneId(),
    val severity: MonitorSeverity = MonitorSeverity.ERROR,
    val category: MonitorCategory = MonitorCategory.SYSTEM,
    val source: String,
    val message: String,
    val exceptionType: String? = null,
    val stackTrace: String? = null,
    val appVersion: String = "unknown",
    val context: Map<String, String> = emptyMap(),
    val fingerprint: String = "",
    val occurrences: Int = 1,
    val lastSeenMs: Long = timestampMs,
    val aiStatus: AiAnalysisStatus = AiAnalysisStatus.NONE,
    val aiAnalysisId: String? = null,
    val isPreservedCrash: Boolean = false
)

@Serializable
data class MonitorAiFinding(
    val id: String = UUID.randomUUID().toString(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val fingerprint: String,
    val title: String,
    val rootCause: String,
    val explanation: String,
    val suggestedSolution: String,
    val confidence: Float,
    val supportingEventIds: List<String> = emptyList(),
    val providerLabel: String = "Rule Engine",
    val isAiGenerated: Boolean = false
)

/**
 * Time formatting helpers that work consistently on both Android and JVM unit tests.
 */
object MonitorTime {
    fun currentTimezoneId(): String = TimeZone.getDefault().id

    fun formatIso(timestampMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US)
        sdf.timeZone = timeZone
        return sdf.format(Date(timestampMs))
    }

    fun formatCompact(timestampMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val sdf = SimpleDateFormat("MMM d, HH:mm:ss", Locale.US)
        sdf.timeZone = timeZone
        return sdf.format(Date(timestampMs))
    }
}

/**
 * Scrubs sensitive data (tokens, API keys, emails, IPs, app paths, URL secrets) from all monitor
 * events before persistence or external AI upload. Reuses [CrashReportScrubber] on top of extra patterns.
 */
object MonitorScrubber {
    private const val MAX_MESSAGE_CHARS = 2_000
    private const val MAX_STACK_CHARS = 12_000
    private const val MAX_CONTEXT_ENTRIES = 20
    private const val MAX_CONTEXT_VALUE_CHARS = 500

    private val googleToken = Regex("""\bya29\.[A-Za-z0-9._-]+|\b1//[A-Za-z0-9._-]{20,}|\bsk-[A-Za-z0-9_-]{12,}|\bAIza[0-9A-Za-z_-]{20,}|\bghp_[A-Za-z0-9]{20,}""")
    private val jsonSecret = Regex("""(?i)("(?:api_?key|access_?token|refresh_?token|password|passwd|secret|authorization|cookie|csrf|x-codeium-csrf-token)"\s*:\s*")([^"]+)(")""")
    private val urlQuerySecret = Regex("""([#?&](?:t|token|key|api_?key|auth|access_token|code|sig)=)[^&\s#"']+""", RegexOption.IGNORE_CASE)
    private val sensitiveKeyNames = setOf(
        "token", "api_key", "apikey", "key", "secret", "password", "passwd",
        "authorization", "auth", "cookie", "csrf", "chat_content", "prompt", "message_body"
    )

    fun scrubText(packageName: String, raw: String, maxChars: Int = MAX_MESSAGE_CHARS): String {
        if (raw.isEmpty()) return ""
        var s = CrashReportScrubber.scrub(packageName, raw)
        s = s.replace(urlQuerySecret) { "${it.groupValues[1]}<hidden>" }
        s = s.replace(jsonSecret) { "${it.groupValues[1]}<hidden>${it.groupValues[3]}" }
        s = s.replace(googleToken, "<hidden>")
        return if (s.length > maxChars) s.take(maxChars) + "… (truncated)" else s
    }

    fun scrubEvent(packageName: String, event: MonitorEvent): MonitorEvent {
        val cleanContext = event.context.entries
            .take(MAX_CONTEXT_ENTRIES)
            .associate { (k, v) ->
                val lower = k.lowercase(Locale.US)
                val cleanVal = if (sensitiveKeyNames.any { lower.contains(it) }) {
                    "<redacted>"
                } else {
                    scrubText(packageName, v, MAX_CONTEXT_VALUE_CHARS)
                }
                k to cleanVal
            }
        return event.copy(
            message = scrubText(packageName, event.message, MAX_MESSAGE_CHARS),
            stackTrace = event.stackTrace?.let { scrubText(packageName, it, MAX_STACK_CHARS) },
            context = cleanContext
        )
    }
}
