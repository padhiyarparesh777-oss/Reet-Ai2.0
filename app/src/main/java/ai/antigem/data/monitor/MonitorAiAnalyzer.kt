package ai.antigem.data.monitor

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.ui.components.pet.PetSettings
import ai.antigem.ui.components.pet.PetVoiceChat
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Transport abstraction for AI error analysis so unit tests can verify retry, consent,
 * offline queueing, rate limiting, and fallback behavior without real network calls.
 */
interface MonitorAiTransport {
    val label: String
    val isConfigured: Boolean
    suspend fun complete(systemPrompt: String, userPrompt: String): Result<String>
}

/**
 * Uses the user's already-configured OpenAI-compatible provider from Pets settings (no hardcoded API keys).
 */
class ConfiguredOpenAiMonitorTransport(
    private val context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
) : MonitorAiTransport {
    @Volatile private var cachedLabel: String = "Configured AI"
    @Volatile private var cachedUrl: String = ""
    @Volatile private var cachedModel: String = ""

    override val label: String get() = cachedLabel
    override val isConfigured: Boolean
        get() = cachedUrl.isNotBlank() && cachedModel.isNotBlank()

    suspend fun refreshConfig() {
        val raw = runCatching { AuthPreferences(context).petSettingsJson.first() }.getOrNull().orEmpty()
        val pet = PetSettings.fromJson(raw)
        cachedUrl = pet.customAiUrl.trim().trimEnd('/')
        cachedModel = pet.customAiModel.trim()
        cachedLabel = if (cachedModel.isNotBlank()) "AI · $cachedModel" else "Configured AI"
    }

    override suspend fun complete(systemPrompt: String, userPrompt: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            refreshConfig()
            val baseUrl = cachedUrl
            val model = cachedModel
            if (baseUrl.isBlank() || model.isBlank()) {
                error("No configured OpenAI-compatible model. Configure Custom AI URL & Model in Settings → Pets → AI & chat auditor.")
            }
            val apiKey = PetVoiceChat.getCustomAiKey(context)
            val endpoint = if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userPrompt))
            val bodyJson = JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("temperature", 0.2)
                .toString()

            val rb = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            if (apiKey.isNotBlank()) rb.header("Authorization", "Bearer $apiKey")

            client.newCall(rb.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: ${text.take(180)}")
                val root = JSONObject(text)
                val content = root.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                    .trim()
                if (content.isBlank()) error("Empty response from AI provider")
                content
            }
        }
    }
}

/**
 * Intelligent AI + rule-based analyzer.
 * - Never sends private chat contents, credentials, or API keys.
 * - Requires explicit user consent before external requests.
 * - Rate-limits requests and queues analysis when offline.
 * - Falls back seamlessly to [MonitorRuleEngine.ruleBasedDiagnosis] whenever AI is unavailable.
 */
class MonitorAiAnalyzer(
    private val collector: MonitorEventCollector,
    private val packageName: String,
    private val transport: MonitorAiTransport,
    private val isOnline: () -> Boolean,
    private val consentGiven: () -> Boolean,
    private val getLastRequestMs: () -> Long,
    private val setLastRequestMs: (Long) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS = 30_000L

        private const val SYSTEM_PROMPT =
            "You are an Android app diagnostics engineer. Analyze the scrubbed error group and respond with ONLY raw JSON " +
                "having keys: title, rootCause, explanation, suggestedSolution, confidence (0.0 to 1.0). " +
                "Be concise, practical, and accurate. Do not invent facts."

        fun isDeviceOnline(context: Context): Boolean = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(false)
    }

    data class AnalysisOutcome(
        val analyzedGroups: Int,
        val aiGroups: Int,
        val ruleFallbackGroups: Int,
        val queuedOfflineGroups: Int,
        val skippedConsentGroups: Int,
        val rateLimited: Boolean,
        val message: String
    )

    suspend fun analyzePending(forceIgnoreRateLimit: Boolean = false): AnalysisOutcome {
        val events = collector.events.value
        val candidates = events
            .filter { it.severity.rank >= MonitorSeverity.WARNING.rank }
            .filter {
                it.aiStatus == AiAnalysisStatus.NONE ||
                    it.aiStatus == AiAnalysisStatus.PENDING ||
                    it.aiStatus == AiAnalysisStatus.SKIPPED_OFFLINE ||
                    it.aiStatus == AiAnalysisStatus.FAILED
            }
        if (candidates.isEmpty()) {
            return AnalysisOutcome(0, 0, 0, 0, 0, false, "No pending warnings or errors to analyze.")
        }

        val grouped = candidates.groupBy { it.fingerprint.ifBlank { it.id } }
            .entries
            .sortedByDescending { entry -> entry.value.maxOf { it.severity.rank * 1_000_000L + it.lastSeenMs % 1_000_000L } }

        val consent = consentGiven()
        val online = isOnline()
        val now = clock()
        val rateLimited = !forceIgnoreRateLimit && getLastRequestMs() > 0 && (now - getLastRequestMs() < minIntervalMs)

        var aiGroups = 0
        var ruleGroups = 0
        var offlineGroups = 0
        var consentGroups = 0

        for ((_, group) in grouped) {
            val ids = group.mapTo(HashSet()) { it.id }
            val ruleFinding = MonitorRuleEngine.ruleBasedDiagnosis(group, now)

            if (!consent) {
                collector.updateAnalysisResults(ids, AiAnalysisStatus.SKIPPED_CONSENT, ruleFinding)
                consentGroups++
                ruleGroups++
                continue
            }

            if (!transport.isConfigured) {
                collector.updateAnalysisResults(ids, AiAnalysisStatus.SKIPPED_CONSENT, ruleFinding)
                ruleGroups++
                continue
            }

            if (!online) {
                collector.updateAnalysisResults(ids, AiAnalysisStatus.SKIPPED_OFFLINE, ruleFinding)
                offlineGroups++
                ruleGroups++
                continue
            }

            if (rateLimited) {
                collector.updateAnalysisResults(ids, AiAnalysisStatus.PENDING, ruleFinding)
                continue
            }

            // Analyze top group with external AI; avoid flooding provider in a single pass.
            if (aiGroups >= 1) {
                collector.updateAnalysisResults(ids, AiAnalysisStatus.PENDING, ruleFinding)
                continue
            }

            setLastRequestMs(now)
            val prompt = buildSafePrompt(group)
            val response = transport.complete(SYSTEM_PROMPT, prompt)
            if (response.isSuccess) {
                val parsed = parseAiFinding(response.getOrThrow(), group, ruleFinding, now)
                collector.updateAnalysisResults(ids, AiAnalysisStatus.ANALYZED, parsed)
                aiGroups++
            } else {
                collector.updateAnalysisResults(ids, AiAnalysisStatus.FAILED, ruleFinding)
                ruleGroups++
            }
        }

        val message = when {
            aiGroups > 0 -> "AI analyzed $aiGroups issue group(s); $ruleGroups handled by rule engine."
            !consent -> "Consent off — analyzed $ruleGroups group(s) locally with rule engine."
            !transport.isConfigured -> "No AI model configured — analyzed $ruleGroups group(s) locally with rule engine."
            !online -> "Offline — queued $offlineGroups group(s) for retry and generated local rule hints."
            rateLimited -> "Rate-limited — queued pending groups for next check."
            else -> "AI unavailable — saved local rule-based diagnosis for $ruleGroups group(s)."
        }

        return AnalysisOutcome(
            analyzedGroups = aiGroups + ruleGroups,
            aiGroups = aiGroups,
            ruleFallbackGroups = ruleGroups,
            queuedOfflineGroups = offlineGroups,
            skippedConsentGroups = consentGroups,
            rateLimited = rateLimited,
            message = message
        )
    }

    internal fun buildSafePrompt(group: List<MonitorEvent>): String {
        val sample = group.maxByOrNull { it.lastSeenMs } ?: return ""
        val totalOccurrences = group.sumOf { it.occurrences.coerceAtLeast(1) }
        val raw = buildString {
            appendLine("App version: ${sample.appVersion}")
            appendLine("Severity: ${sample.severity.name}")
            appendLine("Category: ${sample.category.name}")
            appendLine("Source component: ${sample.source}")
            appendLine("Occurrences: $totalOccurrences")
            appendLine("Exception type: ${sample.exceptionType ?: "none"}")
            appendLine("Message: ${sample.message}")
            if (sample.context.isNotEmpty()) {
                appendLine("Diagnostic context: ${sample.context.entries.joinToString("; ") { "${it.key}=${it.value}" }}")
            }
            sample.stackTrace?.takeIf { it.isNotBlank() }?.let {
                appendLine("Stack trace (top lines):")
                appendLine(it.lines().take(20).joinToString("\n"))
            }
        }
        return MonitorScrubber.scrubText(packageName, raw, maxChars = 3_500)
    }

    private fun parseAiFinding(
        rawText: String,
        group: List<MonitorEvent>,
        fallback: MonitorAiFinding,
        nowMs: Long
    ): MonitorAiFinding {
        val cleaned = rawText
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        val jsonSlice = if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
        val parsed = runCatching { json.decodeFromString<AiResponsePayload>(jsonSlice) }.getOrNull()
            ?: return fallback.copy(providerLabel = "${transport.label} (fallback: rules)")

        return MonitorAiFinding(
            createdAtMs = nowMs,
            fingerprint = fallback.fingerprint,
            title = parsed.title.ifBlank { fallback.title }.take(120),
            rootCause = parsed.rootCause.ifBlank { fallback.rootCause }.take(400),
            explanation = parsed.explanation.ifBlank { fallback.explanation }.take(700),
            suggestedSolution = parsed.suggestedSolution.ifBlank { fallback.suggestedSolution }.take(700),
            confidence = parsed.confidence.coerceIn(0f, 1f),
            supportingEventIds = group.map { it.id }.distinct(),
            providerLabel = transport.label,
            isAiGenerated = true
        )
    }

    @Serializable
    private data class AiResponsePayload(
        val title: String = "",
        val rootCause: String = "",
        val explanation: String = "",
        val suggestedSolution: String = "",
        val confidence: Float = 0.7f
    )
}
