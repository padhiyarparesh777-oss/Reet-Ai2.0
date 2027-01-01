package ai.antigem.data.monitor

import java.util.Locale

/**
 * Deterministic, offline-capable rule engine for classifying events, deduplicating repeated
 * errors, evaluating app health, and generating root-cause hints when AI is unavailable.
 */
object MonitorRuleEngine {
    const val DEFAULT_DEDUP_WINDOW_MS = 10_000L
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    private val volatileNumbers = Regex("""\b\d{4,}\b""")
    private val hexAddresses = Regex("""0x[0-9a-fA-F]+""")
    private val uuids = Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""")
    private val whitespace = Regex("""\s+""")

    fun computeFingerprint(
        category: MonitorCategory,
        source: String,
        exceptionType: String?,
        message: String
    ): String {
        val normalized = message
            .lowercase(Locale.US)
            .replace(uuids, "<uuid>")
            .replace(hexAddresses, "<hex>")
            .replace(volatileNumbers, "<num>")
            .replace(whitespace, " ")
            .trim()
            .take(120)
        val raw = "${category.name}|${source.lowercase(Locale.US)}|${exceptionType.orEmpty().lowercase(Locale.US)}|$normalized"
        return Integer.toHexString(raw.hashCode())
    }

    fun classifyCategory(
        source: String,
        exceptionType: String?,
        message: String,
        fallback: MonitorCategory = MonitorCategory.SYSTEM
    ): MonitorCategory {
        val combined = "$source ${exceptionType.orEmpty()} $message".lowercase(Locale.US)
        return when {
            fallback == MonitorCategory.CRASH || combined.contains("crashhandler") || combined.contains("uncaught") -> MonitorCategory.CRASH
            fallback == MonitorCategory.ANR || combined.contains("application not responding") || combined.contains(" anr") -> MonitorCategory.ANR
            fallback == MonitorCategory.PROCESS_EXIT || combined.contains("exitinfo") -> MonitorCategory.PROCESS_EXIT
            combined.contains("outofmemory") || combined.contains("low memory") || combined.contains("trim_memory") -> MonitorCategory.MEMORY
            combined.contains("io lag") || combined.contains("dispatcher") && combined.contains("lag") -> MonitorCategory.IO_LAG
            combined.contains("timeout") || combined.contains("timed out") || combined.contains("sockettimeout") -> MonitorCategory.TIMEOUT
            combined.contains("voice") || combined.contains("microphone") || combined.contains("audiorecord") || combined.contains("tts") -> MonitorCategory.VOICE
            combined.contains("accessibility") || combined.contains("automation") || combined.contains("activitynotfound") -> MonitorCategory.AUTOMATION
            combined.contains("http ") || combined.contains("grpc") || combined.contains("api") || combined.contains("connectexception") || combined.contains("unknownhost") -> MonitorCategory.API
            combined.contains("foregroundservice") || combined.contains("localserver") || combined.contains("bridge process") -> MonitorCategory.BACKGROUND_SERVICE
            combined.contains("agent") || combined.contains("claude") || combined.contains("codex") || combined.contains("opencode") || combined.contains("dsh") -> MonitorCategory.AGENT
            else -> fallback
        }
    }

    fun classifySeverity(
        category: MonitorCategory,
        exceptionType: String?,
        message: String,
        fallback: MonitorSeverity = MonitorSeverity.ERROR
    ): MonitorSeverity {
        val combined = "${exceptionType.orEmpty()} $message".lowercase(Locale.US)
        return when {
            category == MonitorCategory.CRASH || category == MonitorCategory.ANR -> MonitorSeverity.CRITICAL
            combined.contains("outofmemoryerror") || combined.contains("fatal") || combined.contains("foregroundservicestartnotallowed") -> MonitorSeverity.CRITICAL
            combined.contains("running_critical") || combined.contains("device_shutting_down") -> MonitorSeverity.CRITICAL
            combined.contains("low memory") || combined.contains("trim_memory") || category == MonitorCategory.IO_LAG -> MonitorSeverity.WARNING
            combined.contains("timeout") || combined.contains("429") || combined.contains("503") -> MonitorSeverity.WARNING
            combined.contains("http 401") || combined.contains("http 403") -> MonitorSeverity.ERROR
            else -> fallback
        }
    }

    /**
     * Returns a matching recent event if [candidate] is considered a duplicate within [windowMs].
     */
    fun findDuplicate(
        existing: List<MonitorEvent>,
        candidate: MonitorEvent,
        windowMs: Long = DEFAULT_DEDUP_WINDOW_MS
    ): MonitorEvent? {
        if (candidate.fingerprint.isBlank()) return null
        return existing.lastOrNull { prev ->
            prev.fingerprint == candidate.fingerprint &&
                kotlin.math.abs(candidate.timestampMs - prev.lastSeenMs) <= windowMs
        }
    }

    fun evaluateHealth(
        events: List<MonitorEvent>,
        nowMs: Long,
        enabled: Boolean,
        paused: Boolean,
        startedAtMs: Long,
        lastSuccessfulCheckMs: Long
    ): MonitorHealthSnapshot {
        val total = events.size
        val critical = events.count { it.severity == MonitorSeverity.CRITICAL }
        val errors = events.count { it.severity == MonitorSeverity.ERROR }
        val warnings = events.count { it.severity == MonitorSeverity.WARNING }
        val recent = events.filter { nowMs - it.lastSeenMs <= DAY_MS }
        val recentCritical = recent.count { it.severity == MonitorSeverity.CRITICAL }
        val recentErrors = recent.count { it.severity == MonitorSeverity.ERROR }
        val recentWarnings = recent.count { it.severity == MonitorSeverity.WARNING }
        val active24h = recent.count { it.severity.rank >= MonitorSeverity.WARNING.rank }
        val lastErrorAt = events.filter { it.severity.rank >= MonitorSeverity.ERROR.rank }.maxOfOrNull { it.lastSeenMs }
        val topCategories = recent
            .filter { it.severity.rank >= MonitorSeverity.WARNING.rank }
            .groupingBy { it.category }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(3)
            .map { "${it.key.label} (${it.value})" }

        val rawPenalty = recentCritical * 25 + recentErrors * 10 + recentWarnings * 3
        val score = (100 - rawPenalty).coerceIn(0, 100)

        val level = when {
            !enabled -> MonitorHealthLevel.DISABLED
            paused -> MonitorHealthLevel.PAUSED
            recentCritical > 0 || score < 40 -> MonitorHealthLevel.CRITICAL
            recentErrors > 0 || recentWarnings >= 3 || score < 80 -> MonitorHealthLevel.DEGRADED
            else -> MonitorHealthLevel.HEALTHY
        }

        val summary = when (level) {
            MonitorHealthLevel.DISABLED -> "Monitoring is turned off"
            MonitorHealthLevel.PAUSED -> "Monitoring is paused"
            MonitorHealthLevel.CRITICAL -> "$recentCritical critical and $recentErrors error event(s) in the last 24h"
            MonitorHealthLevel.DEGRADED -> "$recentErrors error and $recentWarnings warning event(s) in the last 24h"
            MonitorHealthLevel.HEALTHY -> if (active24h == 0) "Running smoothly — no warnings or errors in 24h" else "$recentWarnings minor warning(s) in the last 24h"
        }

        return MonitorHealthSnapshot(
            level = level,
            score = score,
            summary = summary,
            totalEvents = total,
            criticalCount = critical,
            errorCount = errors,
            warningCount = warnings,
            activeIssues24h = active24h,
            startedAtMs = startedAtMs,
            uptimeMs = if (startedAtMs > 0 && nowMs >= startedAtMs) nowMs - startedAtMs else 0L,
            lastSuccessfulCheckMs = lastSuccessfulCheckMs,
            lastErrorAtMs = lastErrorAt,
            topCategories = topCategories,
            isMonitoringActive = enabled && !paused
        )
    }

    /**
     * Generates a deterministic rule-based diagnosis for a grouped set of events with the same fingerprint.
     */
    fun ruleBasedDiagnosis(group: List<MonitorEvent>, nowMs: Long = System.currentTimeMillis()): MonitorAiFinding {
        val sample = group.maxByOrNull { it.lastSeenMs } ?: error("Empty event group")
        val count = group.sumOf { it.occurrences.coerceAtLeast(1) }
        val ids = group.map { it.id }.distinct()
        val msgLower = "${sample.exceptionType.orEmpty()} ${sample.message}".lowercase(Locale.US)

        val (title, rootCause, explanation, solution, confidence) = when {
            sample.category == MonitorCategory.MEMORY || msgLower.contains("outofmemory") -> DiagnosisParts(
                "Memory Pressure Detected",
                "High heap or system RAM usage triggered Android memory pressure.",
                "Observed $count event(s) from ${sample.source}. Sustained memory pressure can cause slow rendering or OS background kills.",
                "Close unused chats or WebView tabs, lower pet FPS or image caches, and restart the app if memory remains critical.",
                0.86f
            )
            sample.category == MonitorCategory.ANR || msgLower.contains("application not responding") -> DiagnosisParts(
                "App Freeze / ANR",
                "The main thread was blocked for too long to respond to user input.",
                "Recorded $count ANR event(s). Heavy IO, synchronous bridge calls, or large Compose recompositions on the UI thread can cause freezes.",
                "Check the stack trace and Troubleshoot report for main-thread IO or blocking locks.",
                0.90f
            )
            sample.category == MonitorCategory.CRASH -> DiagnosisParts(
                "Application Crash (${sample.exceptionType?.substringAfterLast('.') ?: "Exception"})",
                sample.message.take(180).ifBlank { "An uncaught exception terminated the app process." },
                "Detected $count crash occurrence(s) in ${sample.source}. Preserved for inspection in crash history.",
                "Inspect the full stack trace, copy or export the scrubbed report, and verify recent code or dependency changes.",
                0.88f
            )
            sample.category == MonitorCategory.TIMEOUT || msgLower.contains("sockettimeout") -> DiagnosisParts(
                "Network / Request Timeout",
                "A remote or local bridge endpoint did not respond within the timeout window.",
                "Occurred $count time(s) in ${sample.source}. Often caused by a stalled hub process, slow network, or proxy routing.",
                "Run Settings → Troubleshoot to check bridge/hub health, Wi-Fi connectivity, and active proxies.",
                0.82f
            )
            sample.category == MonitorCategory.API && (msgLower.contains("401") || msgLower.contains("403") || msgLower.contains("csrf")) -> DiagnosisParts(
                "Authentication / Token Rejected",
                "The server or hub rejected credentials or an expired CSRF/API token.",
                "Observed $count failure(s) from ${sample.source}. API requests fail until the token refreshes or account re-authenticates.",
                "Refresh the hub connection, verify your saved account sign-in, or update the configured API key.",
                0.89f
            )
            sample.category == MonitorCategory.VOICE -> DiagnosisParts(
                "Voice Call / Audio Failure",
                "Voice call connection, microphone capture, or TTS synthesis failed.",
                "Occurred $count time(s) in ${sample.source}. Live voice depends on mic permission, hub WebSocket stability, and active TTS config.",
                "Confirm Microphone permission, test TTS voice output, and inspect hub voice logs in Diagnostics.",
                0.80f
            )
            sample.category == MonitorCategory.AUTOMATION -> DiagnosisParts(
                "Android Automation Failure",
                "An Accessibility or Intent action could not complete on screen.",
                "Recorded $count event(s) in ${sample.source}. Target apps may be missing, locked, or Accessibility service may be disabled.",
                "Ensure Accessibility service is enabled and the target app is installed and unlocked.",
                0.81f
            )
            sample.category == MonitorCategory.IO_LAG -> DiagnosisParts(
                "Dispatcher IO Lag",
                "Background IO threads took longer than expected to respond.",
                "Observed $count lag spike(s) in ${sample.source}. Heavy disk writes or stalled socket reads can saturate the pool.",
                "Review blocked threads in Live Diagnostics and check for stalled HTTP/bridge calls.",
                0.76f
            )
            sample.category == MonitorCategory.BACKGROUND_SERVICE -> DiagnosisParts(
                "Background Server / Service Failure",
                "The local bridge server or background service encountered an error.",
                "Recorded $count failure(s) in ${sample.source}. This can interrupt agent execution and live sync.",
                "Check port conflicts or Linux environment status in Settings → Troubleshoot and restart the server.",
                0.80f
            )
            else -> DiagnosisParts(
                "${sample.category.label} Issue in ${sample.source}",
                sample.message.take(180).ifBlank { "Repeated ${sample.severity.label.lowercase(Locale.US)} event detected." },
                "Grouped $count occurrence(s) from ${sample.source} (category: ${sample.category.label}).",
                "Inspect the event details and stack trace, and run Troubleshoot if the issue keeps repeating.",
                0.65f
            )
        }

        return MonitorAiFinding(
            createdAtMs = nowMs,
            fingerprint = sample.fingerprint,
            title = title,
            rootCause = rootCause,
            explanation = explanation,
            suggestedSolution = solution,
            confidence = confidence,
            supportingEventIds = ids,
            providerLabel = "Rule Engine",
            isAiGenerated = false
        )
    }

    private data class DiagnosisParts(
        val title: String,
        val rootCause: String,
        val explanation: String,
        val suggestedSolution: String,
        val confidence: Float
    )
}
